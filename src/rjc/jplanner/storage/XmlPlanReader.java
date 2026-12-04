/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.storage;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;

import javax.xml.stream.XMLStreamReader;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.TimeSpan;
import rjc.jplanner.plan.calendars.Calendar;
import rjc.jplanner.plan.days.DayType;
import rjc.jplanner.plan.days.WorkPeriod;
import rjc.jplanner.plan.resources.Resource;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.TaskType;
import rjc.table.Utils;
import rjc.table.data.types.Date;
import rjc.table.data.types.DateTime;
import rjc.table.data.types.Time;

/*************************************************************************************************/
/******************************* Reading plan data from XML files ********************************/
/*************************************************************************************************/

public final class XmlPlanReader
{
  private Plan            m_plan;                   // plan currently being populated
  private XMLStreamReader m_xml;                    // underlying StAX cursor for this read
  private String          m_calendarName;           // name of default calendar, resolved once loading finishes
  private boolean         m_adjustedScheduleInputs; // whether loading changed any scheduling quantities

  /******************************************** read *********************************************/
  public Plan read( XMLStreamReader xml ) throws Exception
  {
    // read plan inputs and any retained schedule into a new plan

    // reader must be positioned on the plan-data start element
    if ( !xml.isStartElement() || !xml.getLocalName().equals( XmlLabels.XML_PLAN_DATA ) )
      throw new IOException( "XML reader is not positioned on '" + XmlLabels.XML_PLAN_DATA + "'" );

    m_plan = new Plan();
    m_xml = xml;
    m_calendarName = null;
    m_adjustedScheduleInputs = false;

    // populate a new plan so a failed load leaves the plan owned by PlanContext unchanged
    m_plan.getDayTypes().clear();
    m_plan.getCalendars().clear();
    m_plan.getResources().clear();
    m_plan.getTasks().clear();

    // plan-level attributes (title, default start, format strings etc.) sit on this start element
    processPlanAttributes();

    boolean scheduleRead = false;
    // process known sections; invalid day references or task structure must abort the load
    while ( m_xml.hasNext() )
    {
      m_xml.next();

      // reached the closing tag for plan-data - loading is complete
      if ( m_xml.isEndElement() && m_xml.getLocalName().equals( XmlLabels.XML_PLAN_DATA ) )
      {
        if ( m_plan.getTasks().isEmpty() )
          throw new IOException( "Missing tasks-data containing project task 0" );
        if ( !scheduleRead )
          finishLoad();

        // retained results were calculated before any input was rounded or dropped
        if ( m_adjustedScheduleInputs )
          m_plan.markScheduleOutOfDate();
        return m_plan;
      }

      // ignore text, comments, whitespace etc. between sections
      if ( !m_xml.isStartElement() )
        continue;

      String section = m_xml.getLocalName();
      if ( scheduleRead )
        throw new IOException( "Schedule results must be the last plan section" );
      if ( section.equals( XmlScheduleResults.SECTION ) )
      {
        finishLoad();
        try
        {
          XmlScheduleResults.read( m_plan, m_xml );
        }
        catch ( Exception exception )
        {
          throw new IOException( "Invalid schedule results: " + exception.getMessage(), exception );
        }
        scheduleRead = true;
        continue;
      }

      try
      {
        // dispatch to the handler for this section, based on its element name
        switch ( section )
        {
          case XmlLabels.XML_DAY_DATA -> processDays();
          case XmlLabels.XML_CAL_DATA -> processCalendars();
          case XmlLabels.XML_RES_DATA -> processResources();
          case XmlLabels.XML_TASK_DATA -> processTasks();

          default -> {
            // unrecognised section name - trace and skip its whole subtree
            Utils.trace( "Unhandled element '" + section + "'" );
            skipElement( section );
          }
        }
      }
      catch ( Exception exception )
      {
        // skipped task definitions could silently reparent descendants; preserve the current plan instead
        if ( section.equals( XmlLabels.XML_DAY_DATA ) || section.equals( XmlLabels.XML_TASK_DATA ) )
          throw new IOException( "Invalid " + section + ": " + exception.getMessage(), exception );

        // stop the failed section, trace the problem, and continue with later sections
        Utils.trace( "Error processing element '" + section + "': " + exception.getMessage() );
        skipElement( section );
      }
    }

    // stream ended without ever finding the closing plan-data tag - file is truncated/corrupt
    throw new IOException( "Failed to find end of element '" + XmlLabels.XML_PLAN_DATA + "'" );
  }

  /*********************************** processPlanAttributes *************************************/
  private void processPlanAttributes()
  {
    // process plan attributes updating the plan, except calendar which is handled later
    for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
    {
      String attrib = m_xml.getAttributeLocalName( i );
      String value = m_xml.getAttributeValue( i );

      try
      {
        switch ( attrib )
        {
          case XmlLabels.XML_TITLE -> m_plan.setTitle( value );
          case XmlLabels.XML_START -> m_plan.setDefaultStart( DateTime.parse( value ) );
          case XmlLabels.XML_ROUNDING -> m_plan.setDefaultEndRounding( TimeSpan.parse( value ) );
          // calendar isn't loaded yet at this point, so just remember its name for later lookup
          case XmlLabels.XML_CALENDAR -> m_calendarName = value;
          case XmlLabels.XML_DT_FORMAT -> m_plan.setDateTimeFormat( value );
          case XmlLabels.XML_D_FORMAT -> m_plan.setDateFormat( value );
          case XmlLabels.XML_NOTES -> m_plan.setNotes( value );

          default -> Utils.trace( "Unhandled attribute '" + attrib + "' = '" + value + "'" );
        }
      }
      catch ( Exception exception )
      {
        // a rejected optional attribute must not discard the remaining plan properties
        Utils.trace( "Error processing plan-data attribute '" + attrib + "': " + exception.getMessage() );
      }
    }
  }

  /***************************************** processDays *****************************************/
  private void processDays() throws Exception
  {
    // process day definitions until the end of the day-data section
    while ( m_xml.hasNext() )
    {
      m_xml.next();

      if ( m_xml.isEndElement() && m_xml.getLocalName().equals( XmlLabels.XML_DAY_DATA ) )
        return;

      if ( !m_xml.isStartElement() )
        continue;

      String element = m_xml.getLocalName();
      if ( element.equals( XmlLabels.XML_DAY ) )
      {
        try
        {
          processDay();
        }
        catch ( Exception exception )
        {
          // the collection size is the positional day index because failed definitions are never added.
          throw new IOException( "Day " + m_plan.getDayTypes().size() + ": " + exception.getMessage(), exception );
        }
      }
      else
      {
        // only day elements are expected directly inside day-data
        Utils.trace( "Unhandled element '" + element + "' inside '" + XmlLabels.XML_DAY_DATA + "'" );
        skipElement( element );
      }
    }

    // ran out of stream before finding the closing tag - malformed xml
    throw new IOException( "Failed to find end of element '" + XmlLabels.XML_DAY_DATA + "'" );
  }

  /****************************************** processDay *****************************************/
  private void processDay() throws Exception
  {
    // collect attributes for the current day definition
    String name = null;
    String work = null;

    for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
    {
      String attrib = m_xml.getAttributeLocalName( i );
      String value = m_xml.getAttributeValue( i );

      switch ( attrib )
      {
        // id is positional (list index) not stored on DayType itself - only its format is checked here
        case XmlLabels.XML_ID -> Integer.parseInt( value );
        case XmlLabels.XML_NAME -> name = value;
        case XmlLabels.XML_WORK -> work = value;
        default -> Utils.trace( "Unhandled attribute '" + attrib + "' = '" + value + "'" );
      }
    }

    // collect nested work periods contained by the current day definition
    var periods = new ArrayList<WorkPeriod>();

    while ( m_xml.hasNext() )
    {
      m_xml.next();

      if ( m_xml.isEndElement() && m_xml.getLocalName().equals( XmlLabels.XML_DAY ) )
        break;

      if ( !m_xml.isStartElement() )
        continue;

      String element = m_xml.getLocalName();
      if ( element.equals( XmlLabels.XML_PERIOD ) )
      {
        try
        {
          periods.add( processPeriod() );
        }
        catch ( Exception exception )
        {
          // preserve the nested cause while adding the period's position inside this day definition.
          throw new IOException( "Period " + periods.size() + ": " + exception.getMessage(), exception );
        }
      }
      else
      {
        // only period elements are expected directly inside a day
        Utils.trace( "Unhandled element '" + element + "' inside '" + XmlLabels.XML_DAY + "'" );
        skipElement( element );
      }
    }

    int hundredths = parseHundredths( work, 999, "Day weight" );

    // construct a complete validated definition before changing the collection.
    var day = new DayType( name, hundredths, periods );
    m_plan.getDayTypes().add( day );
  }

  /**************************************** processPeriod ****************************************/
  private WorkPeriod processPeriod() throws Exception
  {
    // read the current work-period attributes
    Time start = null;
    Time end = null;

    for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
    {
      String attrib = m_xml.getAttributeLocalName( i );
      String value = m_xml.getAttributeValue( i );

      switch ( attrib )
      {
        // id is positional only - parsed solely to confirm it is a well-formed integer
        case XmlLabels.XML_ID -> Integer.parseInt( value );
        case XmlLabels.XML_START -> start = Time.parse( value );
        case XmlLabels.XML_END -> end = Time.parse( value );
        default -> Utils.trace( "Unhandled attribute '" + attrib + "' = '" + value + "'" );
      }
    }

    // ignore any unexpected child content before returning the period
    skipElement( XmlLabels.XML_PERIOD );
    return new WorkPeriod( start, end );
  }

  /************************************** processCalendars ***************************************/
  private void processCalendars() throws Exception
  {
    // process calendar definitions until the end of the calendar-data section
    int expectedId = 0;
    while ( m_xml.hasNext() )
    {
      m_xml.next();

      if ( m_xml.isEndElement() && m_xml.getLocalName().equals( XmlLabels.XML_CAL_DATA ) )
        return;

      if ( !m_xml.isStartElement() )
        continue;

      String element = m_xml.getLocalName();
      if ( !element.equals( XmlLabels.XML_CALENDAR ) )
      {
        // only calendar elements are expected directly inside calendar-data
        Utils.trace( "Unhandled element '" + element + "' inside '" + XmlLabels.XML_CAL_DATA + "'" );
        skipElement( element );
        continue;
      }

      try
      {
        processCalendar( expectedId++ );
      }
      catch ( Exception exception )
      {
        // one bad calendar shouldn't stop the rest of the file loading
        Utils.trace( "Error processing calendar " + ( expectedId - 1 ) + ": " + exception.getMessage() );
        skipCurrentElement();
      }
    }

    // ran out of stream before finding the closing tag - malformed xml
    throw new IOException( "Failed to find end of element '" + XmlLabels.XML_CAL_DATA + "'" );
  }

  /**************************************** processCalendar **************************************/
  private void processCalendar( int expectedId ) throws Exception
  {
    // collect attributes for the current calendar definition
    Integer id = null;
    String name = null;
    Date anchor = null;
    for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
    {
      String attrib = m_xml.getAttributeLocalName( i );
      String value = m_xml.getAttributeValue( i );

      switch ( attrib )
      {
        case XmlLabels.XML_ID -> id = Integer.parseInt( value );
        case XmlLabels.XML_NAME -> name = value;
        case XmlLabels.XML_ANCHOR -> anchor = Date.parse( value );
        default -> Utils.trace( "Unhandled attribute '" + attrib + "' = '" + value + "'" );
      }
    }

    // calendar ids must appear in file order - catches reordered or duplicated calendar blocks
    if ( id == null || id != expectedId )
      throw new IOException( "Calendar id must be " + expectedId + " but was " + id );

    var normals = new ArrayList<DayType>();
    // last exception wins on a duplicate date - no explicit duplicate detection here
    var exceptions = new HashMap<Date, DayType>();

    while ( m_xml.hasNext() )
    {
      m_xml.next();

      if ( m_xml.isEndElement() && m_xml.getLocalName().equals( XmlLabels.XML_CALENDAR ) )
        break;

      if ( !m_xml.isStartElement() )
        continue;

      String element = m_xml.getLocalName();
      try
      {
        if ( element.equals( XmlLabels.XML_NORMAL ) )
          // resolves a day-id reference into the actual DayType instance already loaded earlier
          normals.add( m_plan.getDayType( readDayReference() ) );
        else if ( element.equals( XmlLabels.XML_EXCEPTION ) )
        {
          Date date = null;
          Integer day = null;
          for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
          {
            String attrib = m_xml.getAttributeLocalName( i );
            String value = m_xml.getAttributeValue( i );
            if ( attrib.equals( XmlLabels.XML_DATE ) )
              date = Date.parse( value );
            else if ( attrib.equals( XmlLabels.XML_DAY ) )
              day = Integer.parseInt( value );
            else
              Utils.trace( "Unhandled attribute '" + attrib + "' = '" + value + "'" );
          }
          if ( date == null || day == null )
            throw new IOException( "Calendar exception requires date and day" );
          exceptions.put( date, m_plan.getDayType( day ) );
          skipElement( element );
        }
        else
        {
          // only normal and exception elements are expected directly inside a calendar
          Utils.trace( "Unhandled element '" + element + "' inside '" + XmlLabels.XML_CALENDAR + "'" );
          skipElement( element );
        }
      }
      catch ( Exception exception )
      {
        // one bad normal-day or exception entry shouldn't discard the whole calendar
        Utils.trace( "Error processing calendar element '" + element + "': " + exception.getMessage() );
        skipCurrentElement();
      }
    }

    // a calendar with no working days at all is not usable for scheduling
    if ( normals.isEmpty() )
      throw new IOException( "Calendar requires at least one normal day" );

    var calendar = new Calendar( name, anchor, normals.toArray( new DayType[0] ) );
    calendar.getExceptions().putAll( exceptions );
    m_plan.getCalendars().add( calendar );
  }

  /************************************** readDayReference ***************************************/
  private int readDayReference() throws Exception
  {
    // collect the day attribute from the current normal-day element
    Integer day = null;
    for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
    {
      String attrib = m_xml.getAttributeLocalName( i );
      if ( attrib.equals( XmlLabels.XML_DAY ) )
        day = Integer.parseInt( m_xml.getAttributeValue( i ) );
      else if ( !attrib.equals( XmlLabels.XML_ID ) )
        // id itself is expected but carries no useful value here, so it's silently ignored
        Utils.trace( "Unhandled attribute '" + attrib + "' = '" + m_xml.getAttributeValue( i ) + "'" );
    }
    // normal elements have no children, so this only consumes the closing tag
    skipElement( XmlLabels.XML_NORMAL );
    if ( day == null )
      throw new IOException( "Normal calendar day reference is missing" );
    return day;
  }

  /************************************** processResources ***************************************/
  private void processResources() throws Exception
  {
    // pre-size with blank resources so processResource can populate by id in any order
    int count = readCount();
    var resources = m_plan.getResources();
    resources.clear();
    for ( int i = 0; i < count; i++ )
      resources.add( new Resource() );

    // process individual resource elements until the end of the resource-data section
    while ( m_xml.hasNext() )
    {
      m_xml.next();
      if ( m_xml.isEndElement() && m_xml.getLocalName().equals( XmlLabels.XML_RES_DATA ) )
      {
        // ids may have been applied out of order, so rebuild any cached id/name lookups now
        resources.invalidateLookup();
        return;
      }
      if ( !m_xml.isStartElement() )
        continue;

      String element = m_xml.getLocalName();
      if ( !element.equals( XmlLabels.XML_RESOURCE ) )
      {
        // only resource elements are expected directly inside resource-data
        Utils.trace( "Unhandled element '" + element + "' inside '" + XmlLabels.XML_RES_DATA + "'" );
        skipElement( element );
        continue;
      }

      try
      {
        processResource( count );
      }
      catch ( Exception exception )
      {
        // one bad resource leaves its slot blank rather than aborting the whole section
        Utils.trace( "Error processing resource: " + exception.getMessage() );
        skipCurrentElement();
      }
    }

    // ran out of stream before finding the closing tag - malformed xml
    throw new IOException( "Failed to find end of element '" + XmlLabels.XML_RES_DATA + "'" );
  }

  /*************************************** processResource ***************************************/
  private void processResource( int count ) throws Exception
  {
    // reads a single resource element's attributes into the resource already pre-allocated at its id
    Integer id = null;
    for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
      if ( m_xml.getAttributeLocalName( i ).equals( XmlLabels.XML_ID ) )
        id = Integer.parseInt( m_xml.getAttributeValue( i ) );

    // id must resolve to one of the slots pre-allocated by processResources
    if ( id == null || id < 0 || id >= count )
      throw new IOException( "Invalid resource id: " + id );

    Resource resource = m_plan.getResource( id );
    for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
    {
      String attrib = m_xml.getAttributeLocalName( i );
      String value = m_xml.getAttributeValue( i );
      try
      {
        // each branch returns null on success, or a description of why the value was rejected
        String problem = switch ( attrib )
        {
          case XmlLabels.XML_ID -> null;
          case XmlLabels.XML_INITIALS -> resource.setValue( Resource.FIELD.Initials.ordinal(), value, true );
          case XmlLabels.XML_NAME -> resource.setValue( Resource.FIELD.Name.ordinal(), value, true );
          case XmlLabels.XML_ORG -> resource.setValue( Resource.FIELD.Organisation.ordinal(), value, true );
          case XmlLabels.XML_GROUP -> resource.setValue( Resource.FIELD.Group.ordinal(), value, true );
          case XmlLabels.XML_ROLE -> resource.setValue( Resource.FIELD.Role.ordinal(), value, true );
          case XmlLabels.XML_ALIAS -> resource.setValue( Resource.FIELD.Alias.ordinal(), value, true );
          case XmlLabels.XML_START -> resource.setValue( Resource.FIELD.Start.ordinal(), Date.parse( value ), true );
          case XmlLabels.XML_END -> resource.setValue( Resource.FIELD.End.ordinal(), Date.parse( value ), true );
          case XmlLabels.XML_AVAIL -> {
            int hundredths = parseHundredths( value, 9_999_999, "Resource availability" );
            yield resource.setValue( Resource.FIELD.Available.ordinal(), hundredths / 100.0, true );
          }
          // calendar is referenced by id, resolved against calendars already loaded earlier
          case XmlLabels.XML_CALENDAR -> resource.setValue( Resource.FIELD.Calendar.ordinal(),
              m_plan.getCalendar( Integer.parseInt( value ) ), true );
          case XmlLabels.XML_COMMENT -> resource.setValue( Resource.FIELD.Comment.ordinal(), value, true );
          case XmlLabels.XML_COST -> "TODO loading resource attribute '" + attrib + "'";
          default -> "Unhandled attribute '" + attrib + "' = '" + value + "'";
        };
        if ( problem != null )
          Utils.trace( "Resource " + id + ": " + problem );
      }
      catch ( Exception exception )
      {
        // keep the resource, but its retained schedule cannot be current if its capacity was discarded
        if ( attrib.equals( XmlLabels.XML_AVAIL ) )
          m_adjustedScheduleInputs = true;
        Utils.trace( "Resource " + id + " attribute '" + attrib + "': " + exception.getMessage() );
      }
    }
    // resource elements have no children, so this only consumes the closing tag
    skipElement( XmlLabels.XML_RESOURCE );
  }

  /*************************************** parseHundredths ***************************************/
  private int parseHundredths( String value, int maximum, String label )
  {
    // read plain decimal digits and round legacy excess precision half up
    String text = value == null ? "" : value.trim();
    if ( !text.matches( "[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)" ) )
      throw new IllegalArgumentException( label + " must be a plain decimal number" );

    int start = text.charAt( 0 ) == '+' || text.charAt( 0 ) == '-' ? 1 : 0;
    int point = text.indexOf( '.' );
    int wholeEnd = point < 0 ? text.length() : point;
    int whole = start == wholeEnd ? 0 : Integer.parseInt( text, start, wholeEnd, 10 );
    if ( whole > maximum / 100 )
      throw new IllegalArgumentException( label + " must be between 0 and " + maximum / 100.0 );

    int fractionStart = point < 0 ? text.length() : point + 1;
    int firstDiscarded = Math.min( fractionStart + 2, text.length() );
    int hundredths = whole * 100;
    if ( fractionStart < firstDiscarded )
      hundredths += 10 * ( text.charAt( fractionStart ) - '0' );
    if ( fractionStart + 1 < firstDiscarded )
      hundredths += text.charAt( fractionStart + 1 ) - '0';

    boolean changed = false;
    for ( int index = firstDiscarded; index < text.length(); index++ )
      if ( text.charAt( index ) != '0' )
      {
        changed = true;
        break;
      }

    // check the original value so excess digits cannot hide a negative or out-of-range input
    if ( hundredths > maximum || hundredths == maximum && changed
        || text.charAt( 0 ) == '-' && ( hundredths != 0 || changed ) )
      throw new IllegalArgumentException( label + " must be between 0 and " + maximum / 100.0 );

    m_adjustedScheduleInputs |= changed;
    return changed && text.charAt( firstDiscarded ) >= '5' ? hundredths + 1 : hundredths;
  }

  /**************************************** processTasks *****************************************/
  private void processTasks() throws Exception
  {
    // pre-size with blank tasks so processTask can populate by id in any order
    int count = readCount();
    var tasks = m_plan.getTasks();
    if ( count == 0 )
      throw new IOException( "Task count must include project task 0" );
    if ( !tasks.isEmpty() )
      throw new IOException( "Duplicate tasks-data section" );
    for ( int i = 0; i < count; i++ )
      tasks.add( new Task() );

    // collect references and indentation per task id, applying them only once every task exists
    var predecessors = new String[count];
    var resources = new String[count];
    var indents = new int[count];
    var seen = new boolean[count];

    while ( m_xml.hasNext() )
    {
      m_xml.next();
      if ( m_xml.isEndElement() && m_xml.getLocalName().equals( XmlLabels.XML_TASK_DATA ) )
      {
        // missing indent attributes retain zero; validate only after all titles and row positions are known
        tasks.setIndents( indents );

        // now that every task slot is populated, cross-references can finally be resolved
        for ( int id = 0; id < count; id++ )
        {
          applyTaskReference( id, Task.FIELD.Predecessors, predecessors[id] );
          applyTaskReference( id, Task.FIELD.Resources, resources[id] );
        }
        return;
      }
      if ( !m_xml.isStartElement() )
        continue;

      String element = m_xml.getLocalName();
      if ( !element.equals( XmlLabels.XML_TASK ) )
      {
        // only task elements are expected directly inside tasks-data
        Utils.trace( "Unhandled element '" + element + "' inside '" + XmlLabels.XML_TASK_DATA + "'" );
        skipElement( element );
        continue;
      }

      processTask( indents, seen, predecessors, resources );
    }

    // ran out of stream before finding the closing tag - malformed xml
    throw new IOException( "Failed to find end of element '" + XmlLabels.XML_TASK_DATA + "'" );
  }

  /***************************************** processTask *****************************************/
  private void processTask( int[] indents, boolean[] seen, String[] predecessors, String[] resources ) throws Exception
  {
    // read the current task's id attribute, which must resolve to one of the pre-allocated slots
    Integer id = null;
    for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
      if ( m_xml.getAttributeLocalName( i ).equals( XmlLabels.XML_ID ) )
        id = Integer.parseInt( m_xml.getAttributeValue( i ) );

    // id must resolve to one of the slots pre-allocated by processTasks
    if ( id == null || id < 0 || id >= indents.length )
      throw new IOException( "Invalid task id: " + id );
    if ( seen[id] )
      throw new IOException( "Duplicate task id: " + id );
    seen[id] = true;

    // indentation cannot use the optional-attribute fallback because a default could change the hierarchy
    String indent = m_xml.getAttributeValue( null, XmlLabels.XML_INDENT );
    if ( indent != null )
      try
      {
        indents[id] = Integer.parseInt( indent );
      }
      catch ( NumberFormatException exception )
      {
        throw new IOException( "Task " + id + " has invalid indentation: '" + indent + "'", exception );
      }

    for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
    {
      String attrib = m_xml.getAttributeLocalName( i );
      String value = m_xml.getAttributeValue( i );
      try
      {
        // each branch returns null on success, or a description of why the value was rejected
        String problem = switch ( attrib )
        {
          case XmlLabels.XML_ID, XmlLabels.XML_INDENT -> null;
          case XmlLabels.XML_TITLE -> m_plan.getTasks().setValue( id, Task.FIELD.Title.ordinal(), value, true );
          case XmlLabels.XML_DURATION -> m_plan.getTasks().setValue( id, Task.FIELD.Duration.ordinal(),
              new TimeSpan( value ), true );
          case XmlLabels.XML_TYPE -> m_plan.getTasks().setValue( id, Task.FIELD.Type.ordinal(),
              TaskType.valueOf( value ), true );
          case XmlLabels.XML_WORK -> m_plan.getTasks().setValue( id, Task.FIELD.Work.ordinal(), TimeSpan.parse( value ),
              true );
          case XmlLabels.XML_PRIORITY -> m_plan.getTasks().setValue( id, Task.FIELD.Priority.ordinal(),
              Integer.parseInt( value ), true );
          case XmlLabels.XML_START -> m_plan.getTasks().setValue( id, Task.FIELD.Start.ordinal(),
              DateTime.parse( value ), true );
          case XmlLabels.XML_END -> m_plan.getTasks().setValue( id, Task.FIELD.End.ordinal(), DateTime.parse( value ),
              true );
          case XmlLabels.XML_DEADLINE -> m_plan.getTasks().setValue( id, Task.FIELD.Deadline.ordinal(),
              DateTime.parse( value ), true );
          case XmlLabels.XML_ROUNDING -> m_plan.getTasks().setValue( id, Task.FIELD.Rounding.ordinal(),
              TimeSpan.parse( value ), true );
          case XmlLabels.XML_COMMENT -> m_plan.getTasks().setValue( id, Task.FIELD.Comment.ordinal(), value, true );
          // deferred until all tasks/resources exist - see processTasks and applyTaskReference
          case XmlLabels.XML_PREDS -> {
            predecessors[id] = value;
            yield null;
          }
          case XmlLabels.XML_RESOURCES -> {
            resources[id] = value;
            yield null;
          }
          // not yet supported by the data model - trace so gaps in loaded data are visible
          case XmlLabels.XML_COST -> "TODO loading task attribute '" + attrib + "'";
          default -> "Unhandled attribute '" + attrib + "' = '" + value + "'";
        };
        if ( problem != null )
          Utils.trace( "Task " + id + ": " + problem );
      }
      catch ( Exception exception )
      {
        // a single bad attribute is dropped rather than losing the rest of the task
        Utils.trace( "Task " + id + " attribute '" + attrib + "': " + exception.getMessage() );
      }
    }
    // task elements have no children, so this only consumes the closing tag
    skipElement( XmlLabels.XML_TASK );
  }

  /************************************* applyTaskReference **************************************/
  private void applyTaskReference( int id, Task.FIELD field, String value )
  {
    // nothing was stashed for this task, so there's nothing to resolve
    if ( value == null )
      return;

    String problem = m_plan.getTasks().setValue( id, field.ordinal(), value, true );
    if ( problem != null )
      Utils.trace( "Task " + id + " " + field + ": " + problem );
  }

  /****************************************** readCount ******************************************/
  private int readCount() throws IOException
  {
    // read the count attribute from the current section's start element, which must be present and non-negative
    String value = m_xml.getAttributeValue( null, XmlLabels.XML_COUNT );
    if ( value == null )
      throw new IOException( "Missing '" + XmlLabels.XML_COUNT + "' attribute on '" + m_xml.getLocalName() + "'" );

    int count = Integer.parseInt( value );
    if ( count < 0 )
      throw new IOException( "Invalid count: " + count );
    return count;
  }

  /***************************************** finishLoad ******************************************/
  private void finishLoad()
  {
    // resolve the default calendar by name, if one was specified in the plan-data attributes
    for ( var calendar : m_plan.getCalendars() )
      if ( calendar.getName().equals( m_calendarName ) )
      {
        m_plan.setDefaultCalendar( calendar );
        return;
      }

    if ( !m_plan.getCalendars().isEmpty() )
    {
      // named calendar wasn't found (missing, renamed, or file never had one) - fall back rather than fail the whole load
      Utils.trace( "Default calendar '" + m_calendarName + "' not found; using calendar 0" );
      m_plan.setDefaultCalendar( m_plan.getCalendar( 0 ) );
    }
    else
      // calendar-data section was absent or empty - plan has no calendars at all
      Utils.trace( "No calendars loaded" );
  }

  /************************************** skipCurrentElement *************************************/
  private void skipCurrentElement() throws Exception
  {
    // only skip if the reader is positioned on a start element, otherwise do nothing
    if ( m_xml.isStartElement() )
      skipElement( m_xml.getLocalName() );
  }

  /***************************************** skipElement *****************************************/
  private void skipElement( String element ) throws Exception
  {
    // consume the remainder of the current element, including nested elements
    int depth = 1;
    while ( depth > 0 && m_xml.hasNext() )
    {
      m_xml.next();

      // each nested start element must be matched by its own end element before we're done
      if ( m_xml.isStartElement() )
        depth++;
      else if ( m_xml.isEndElement() )
        depth--;
    }

    if ( depth != 0 )
      throw new IOException( "Failed to find end of element '" + element + "'" );
  }

}
