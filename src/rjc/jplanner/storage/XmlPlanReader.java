
package rjc.jplanner.storage;

import java.io.IOException;
import java.time.DateTimeException;
import java.util.LinkedHashSet;

import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.TimeSpan;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.storage.XmlTraversal.SavedRecord;
import rjc.table.data.types.DateTime;

/*************************************************************************************************/
/******************************* Reading plan data from XML files ********************************/
/*************************************************************************************************/

public final class XmlPlanReader
{
  // detached plan and the first parser error when its readable prefix was used
  record Read( Plan plan, XMLStreamException syntax )
  {
  }

  // final calendar and resource bindings for a candidate, with their recovery decisions
  private record ResolvedInputs( PlanLoadReport report, XmlResourceReader.Recovery resources, boolean changedDefault )
  {
  }

  /******************************************** read *********************************************/
  public Plan read( XMLStreamReader xml ) throws Exception
  {
    // read plan data for stream callers that only consume the plan
    return readCandidate( xml, new PlanLoadReport(), false ).plan();
  }

  /**************************************** readCandidate ****************************************/
  Read readCandidate( XMLStreamReader xml, PlanLoadReport report, boolean allowPrefix )
      throws IOException, XMLStreamException
  {
    // coordinate one streaming read into a detached plan
    if ( !xml.isStartElement() || !xml.getLocalName().equals( XmlLabels.XML_PLAN_DATA ) )
      throw new IOException( "XML reader is not positioned on '" + XmlLabels.XML_PLAN_DATA + "'" );

    var plan = new Plan();
    String namespace = xml.getNamespaceURI();
    var properties = XmlTraversal.snapshot( xml, report, XmlLabels.XML_PLAN_DATA, null );
    boolean usableProperty = readProperties( plan, properties, report );
    var calendars = new XmlDayCalendarReader();
    var resources = new XmlResourceReader();
    var tasks = new XmlTaskReader();
    XmlTaskReader.Outline outline = null;
    ResolvedInputs inputs = null;
    XmlScheduleResults schedule = null;
    boolean scheduleSeen = false;
    var completedSections = new LinkedHashSet<String>();
    String section = null;
    XMLStreamException syntax = null;

    try
    {
      while ( true )
      {
        if ( !xml.hasNext() )
          throw new XMLStreamException( "Failed to find end of plan data", xml.getLocation() );
        xml.next();
        if ( xml.isEndElement() )
          break;
        if ( !xml.isStartElement() )
        {
          report.unexpectedText( xml, XmlLabels.XML_PLAN_DATA, null );
          continue;
        }

        if ( XmlTraversal.skipForeignElement( xml, namespace, report, XmlLabels.XML_PLAN_DATA, null ) )
          continue;
        section = xml.getLocalName();
        if ( inputs != null && isInputSection( section ) )
        {
          // a later input can change references already bound by the cache
          if ( schedule != null )
            report.record( xml.getLocation(), XmlLabels.XML_SCHEDULE_RESULTS, null, null, section,
                "Schedule results must follow all plan input sections", "Opened the plan without the saved schedule" );
          schedule = null;
          inputs = null;
        }

        switch ( section )
        {
          case XmlLabels.XML_DAY_DATA -> calendars.readDays( xml, report );
          case XmlLabels.XML_CAL_DATA -> calendars.readCalendars( xml, report );
          case XmlLabels.XML_RES_DATA -> resources.read( xml, report );
          case XmlLabels.XML_TASK_DATA -> {
            outline = null;
            tasks.read( xml, report );
          }
          case XmlLabels.XML_SCHEDULE_RESULTS -> {
            if ( scheduleSeen )
            {
              schedule = null;
              report.record( xml.getLocation(), XmlLabels.XML_SCHEDULE_RESULTS, null, null, null,
                  "Multiple schedule results sections", "Opened the plan without the saved schedule" );
              XmlTraversal.skipElement( xml );
            }
            else
            {
              // version 3 follows its inputs, so the primitive allocation builder can bind them directly
              inputs = resolveInputs( plan, properties, calendars, resources );
              if ( tasks.hasSection() )
                outline = tasks.resolve( plan.getTasks(), false );
              schedule = XmlScheduleResults.readHeader( plan, xml, report, inputs.resources(), outline );
              if ( schedule != null )
                schedule.readRecords( xml );
            }
            scheduleSeen = true;
          }
          default -> {
            report.unsupportedElement( xml, XmlLabels.XML_PLAN_DATA, null );
            XmlTraversal.skipElement( xml );
          }
        }
        if ( isInputSection( section ) || XmlLabels.XML_SCHEDULE_RESULTS.equals( section ) )
          completedSections.add( section );
        section = null;
      }
    }
    catch ( XMLStreamException failure )
    {
      // terminate the original stream at its first syntax error and use only staged records
      if ( !allowPrefix || XmlTraversal.inputFailure( failure ) != null )
        throw failure;
      syntax = failure;
    }

    if ( inputs == null )
      inputs = resolveInputs( plan, properties, calendars, resources );
    report.append( inputs.report() );
    boolean tasksIncomplete = XmlLabels.XML_TASK_DATA.equals( section );
    if ( outline == null && tasks.hasSection() )
      outline = tasks.resolve( plan.getTasks(), tasksIncomplete );
    if ( outline != null )
      report.append( outline.report() );

    boolean usableTasks = outline != null && outline.usable();
    if ( usableTasks && tasksIncomplete && plan.getTask( 0 ).isBlank() )
      usableTasks = plan.getTasks().getNotNullCount() > 0; // an isolated blank root is structural, not a recovered task
    if ( !usableTasks && !usableProperty && plan.getDayTypes().size() == 0 && plan.getCalendars().isEmpty()
        && plan.getResources().getNotNullCount() == 0 )
    {
      if ( syntax != null )
        throw syntax;
      throw new IOException( "Plan data contains no usable inputs" );
    }

    boolean changedTaskInputs = false;
    if ( outline == null )
    {
      // standalone properties, days, calendars or resources can form an editable plan
      plan.getTasks().add( new Task() );
      report.record( properties.position(), XmlLabels.XML_TASK_DATA, "0", XmlLabels.XML_ID,
          "The tasks section is missing", "Supplied a blank project row" );
    }
    else
      changedTaskInputs = tasks.applyReferences( plan.getTasks(), outline, plan.getResources(), inputs.resources(),
          report ) || outline.changedInputs();
    if ( schedule != null )
      schedule.publish( changedTaskInputs || inputs.changedDefault(),
          syntax != null && XmlLabels.XML_SCHEDULE_RESULTS.equals( section ) );

    if ( syntax != null )
    {
      String action = section == null ? "Reading stopped between plan sections or before the plan-data closing tag."
          : "The " + section + " section was incomplete. Used only complete records.";
      if ( !completedSections.isEmpty() )
        action += " Finished reading " + String.join( ", ", completedSections ) + ".";
      action += " Recovered " + plan.getDayTypes().size() + " day types, " + plan.getCalendars().size() + " calendars, "
          + plan.getResources().getNotNullCount() + " named resources and " + plan.getTasks().getNotNullCount()
          + " task rows (plus the project row).";
      report.recoveredSyntax( syntax, section == null ? XmlLabels.XML_PLAN_DATA : section, action );
    }
    return new Read( plan, syntax );
  }

  /**************************************** isInputSection ****************************************/
  private static boolean isInputSection( String section )
  {
    // these sections can affect the identities or inputs used by cached results
    return switch ( section )
    {
      case XmlLabels.XML_DAY_DATA, XmlLabels.XML_CAL_DATA, XmlLabels.XML_RES_DATA, XmlLabels.XML_TASK_DATA -> true;
      default -> false;
    };
  }

  /**************************************** readProperties ****************************************/
  private static boolean readProperties( Plan plan, SavedRecord properties, PlanLoadReport report )
  {
    // recover each usable plan property independently and retain defaults for rejected values
    boolean usable = false;
    for ( var entry : properties.fields().entrySet() )
    {
      String field = entry.getKey();
      String value = entry.getValue();
      try
      {
        boolean read = true;
        switch ( field )
        {
          case XmlLabels.XML_TITLE -> plan.setTitle( value );
          case XmlLabels.XML_START -> plan.setDefaultStart( value.isBlank() ? null : DateTime.parse( value ) );
          case XmlLabels.XML_ROUNDING -> plan.setDefaultEndRounding( TimeSpan.parse( value ) );
          case XmlLabels.XML_CALENDAR, XmlLabels.XML_CALENDAR_UNSET -> read = false; // defer default calendar resolution
          case XmlLabels.XML_DT_FORMAT -> plan.setDateTimeFormat( value );
          case XmlLabels.XML_D_FORMAT -> plan.setDateFormat( value );
          case XmlLabels.XML_NOTES -> plan.setNotes( value );
          default -> {
            read = false;
            report.record( properties.field( field ), XmlLabels.XML_PLAN_DATA, null, field, "Unsupported attribute",
                "Skipped the attribute" );
          }
        }
        usable |= read && !value.isBlank();
      }
      catch ( IllegalArgumentException | DateTimeException | ArithmeticException failure )
      {
        String replacement = switch ( field )
        {
          case XmlLabels.XML_START -> "Left the default start unset. Set a default start before scheduling";
          case XmlLabels.XML_DT_FORMAT -> "Used date-time format '" + plan.getDateTimeFormat() + "'";
          case XmlLabels.XML_D_FORMAT -> "Used date format '" + plan.getDateFormat() + "'";
          case XmlLabels.XML_ROUNDING -> "Used no default end rounding";
          default -> "Kept the default value";
        };
        report.record( properties.field( field ), XmlLabels.XML_PLAN_DATA, null, field, failure.getMessage(),
            replacement );
      }
    }
    return usable;
  }

  /**************************************** resolveInputs *****************************************/
  private static ResolvedInputs resolveInputs( Plan plan, SavedRecord properties, XmlDayCalendarReader calendars,
      XmlResourceReader resources )
  {
    // keep these decisions provisional until the last input section is known
    var report = new PlanLoadReport();
    var savedCalendar = properties.field( XmlLabels.XML_CALENDAR );
    var unset = properties.field( XmlLabels.XML_CALENDAR_UNSET );
    boolean explicitlyUnset = "true".equals( unset.value() )
        && ( savedCalendar.value() == null || savedCalendar.value().isBlank() );
    if ( unset.value() != null && !explicitlyUnset )
      report.record( unset, XmlLabels.XML_PLAN_DATA, null, XmlLabels.XML_CALENDAR_UNSET,
          "An unset calendar marker requires 'true' and no named default", "Ignored the unset calendar marker" );
    boolean changedDefault = calendars.resolve( plan, report, savedCalendar, explicitlyUnset );
    var savedStart = properties.field( XmlLabels.XML_START );
    if ( plan.getDefaultStart() == null )
    {
      // a missing legacy start is an editable limitation, and a rejected value already has its own diagnostic
      if ( savedStart.value() == null || savedStart.value().isBlank() )
        report.notice( savedStart, XmlLabels.XML_PLAN_DATA, XmlLabels.XML_START, "The plan has no default start",
            "Set a default start before scheduling" );
      changedDefault = true;
    }
    return new ResolvedInputs( report, resources.resolve( plan, calendars, report ), changedDefault );
  }
}
