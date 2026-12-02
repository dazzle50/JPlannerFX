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
import java.util.EnumSet;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.Plan.ScheduleOutcome;
import rjc.jplanner.plan.TimeSpan;
import rjc.jplanner.plan.TimeSpan.Unit;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.TaskCalculatedValues;
import rjc.jplanner.plan.tasks.TaskTiming;
import rjc.jplanner.plan.tasks.TaskWarning;
import rjc.table.data.types.DateTime;

/*************************************************************************************************/
/******************** Reads and writes retained results for bounded scheduling *******************/
/*************************************************************************************************/

final class XmlScheduleResults
{
  static final String         SECTION = "schedule-results"; // plan section for a retained attempt
  private static final String VERSION = "1";                // bounded results with empty allocation storage
  private static final String RESULT  = "task-result";      // ordinary or project result keyed by task id

  /***************************************** constructor *****************************************/
  private XmlScheduleResults()
  {
    // keep this XML mapper static
  }

  /******************************************** write ********************************************/
  static void write( Plan plan, XmlWriter xml ) throws IOException
  {
    // write cached results independently of the current task inputs
    if ( plan.getAllocations().size() != 0 )
      throw new IOException( "Saving scheduling results with allocations is not supported" );
    if ( plan.getScheduleOutcome() == ScheduleOutcome.NONE )
      return;

    xml.startElement( SECTION );
    xml.attribute( "version", VERSION );
    xml.attribute( "outcome", plan.getScheduleOutcome().name() );
    boolean stale = plan.isScheduleOutOfDate();
    xml.attribute( "out-of-date", stale );
    optionalAttribute( xml, "reason", plan.getScheduleReason() );
    boolean complete = plan.getScheduleOutcome() == ScheduleOutcome.COMPLETE && !stale;
    boolean emptyProject = complete && plan.getTasks().getNotNullCount() == 0;
    for ( int row = 0; row < plan.getTasks().size(); row++ )
    {
      Task task = plan.getTask( row );
      if ( row != 0 && task.isBlank() )
        continue;

      var timing = task.getRetainedTiming();
      var values = task.getCalculatedValues();
      if ( complete )
        validateComplete( task, row, emptyProject, timing, values );
      else if ( !stale )
        validatePartialDates( row, timing );

      xml.startElement( RESULT );
      xml.attribute( XmlLabels.XML_ID, row );
      optionalAttribute( xml, XmlLabels.XML_START, timing.getStart() );
      optionalAttribute( xml, XmlLabels.XML_END, timing.getEnd() );
      optionalAttribute( xml, "rounded-end", timing.getRoundedEnd() );
      optionalAttribute( xml, "start-status", timing.getStartStatus() );
      optionalAttribute( xml, "end-status", timing.getEndStatus() );

      optionalAttribute( xml, XmlLabels.XML_DURATION, values.getDuration() );
      optionalAttribute( xml, "duration-unit",
          values.getDurationUnit() == null ? null : values.getDurationUnit().name() );
      optionalAttribute( xml, "work-millis", values.getWorkMillis() );
      optionalAttribute( xml, "work-days", values.getWorkDays() );
      if ( !task.getWarnings().isEmpty() )
        xml.attribute( "warnings",
            String.join( " ", task.getWarnings().stream().sorted().map( TaskWarning::name ).toList() ) );
      xml.endElement();
    }
    xml.endElement();
  }

  /*************************************** optionalAttribute *************************************/
  private static void optionalAttribute( XmlWriter xml, String name, Object value ) throws IOException
  {
    // omit attributes for unavailable values
    if ( value != null )
      xml.attribute( name, value );
  }

  /********************************************* read ********************************************/
  static void read( Plan plan, XMLStreamReader xml ) throws IOException, XMLStreamException
  {
    // restore one retained attempt after its task inputs and row identities have been loaded
    if ( plan.getTasks().isEmpty() )
      throw new IOException( "Schedule results must follow task data" );
    if ( !VERSION.equals( attribute( xml, "version" ) ) )
      throw new IOException( "Unsupported schedule results version" );
    var outcome = ScheduleOutcome.valueOf( attribute( xml, "outcome" ) );
    String freshness = attribute( xml, "out-of-date" );
    if ( !( "true".equals( freshness ) || "false".equals( freshness ) ) )
      throw new IOException( "Invalid schedule result freshness" );
    boolean stale = Boolean.parseBoolean( freshness );
    String reason = attribute( xml, "reason" );

    boolean[] seen = new boolean[plan.getTasks().size()];
    boolean complete = outcome == ScheduleOutcome.COMPLETE && !stale;
    boolean emptyProject = complete && plan.getTasks().getNotNullCount() == 0;
    while ( xml.nextTag() == XMLStreamConstants.START_ELEMENT )
    {
      if ( !RESULT.equals( xml.getLocalName() ) )
        throw new IOException( "Unexpected schedule result element " + xml.getLocalName() );
      int row = Integer.parseInt( attribute( xml, XmlLabels.XML_ID ) );
      if ( row < 0 || row >= seen.length || seen[row] || row != 0 && plan.getTask( row ).isBlank() )
        throw new IOException( "Invalid or duplicated scheduled task id " + row );

      readTask( plan, xml, row, stale, complete, emptyProject );
      seen[row] = true;
      if ( xml.nextTag() != XMLStreamConstants.END_ELEMENT )
        throw new IOException( "Task result must have no nested elements" );
    }
    for ( int row = 0; row < seen.length; row++ )
      if ( !seen[row] && ( row == 0 || !plan.getTask( row ).isBlank() ) )
        throw new IOException( "Missing schedule result for task " + row );

    // restore cached results without rerunning admission against possibly edited inputs
    plan.setScheduleOutcome( outcome, reason );
    if ( stale )
      plan.markScheduleOutOfDate();
  }

  /******************************************* readTask ******************************************/
  private static void readTask( Plan plan, XMLStreamReader xml, int row, boolean stale, boolean complete,
      boolean emptyProject ) throws IOException
  {
    // read and install cached dates, quantities and warnings for one task
    var timing = new TaskTiming( date( xml, XmlLabels.XML_START ), date( xml, XmlLabels.XML_END ),
        attribute( xml, "start-status" ), attribute( xml, "end-status" ), date( xml, "rounded-end" ) );
    String unit = attribute( xml, "duration-unit" );
    var values = new TaskCalculatedValues( number( xml, XmlLabels.XML_DURATION ),
        unit == null ? null : Unit.valueOf( unit ), number( xml, "work-millis" ), number( xml, "work-days" ) );
    var warnings = EnumSet.noneOf( TaskWarning.class );
    String codes = attribute( xml, "warnings" );
    if ( codes != null )
      for ( String code : codes.split( " ", -1 ) )
        if ( !warnings.add( TaskWarning.valueOf( code ) ) )
          throw new IOException( "Duplicate scheduling warning for task " + row );

    Task task = plan.getTask( row );
    if ( complete )
      validateComplete( task, row, emptyProject, timing, values );
    else if ( !stale )
      validatePartialDates( row, timing );

    // only stale results may have fixed dates that differ from the current inputs
    if ( row == 0 )
      plan.getTasks().setProjectTiming( timing );
    else if ( stale )
      task.restoreStaleTiming( timing );
    else
      task.setTiming( timing );
    task.setCalculatedValues( values );
    task.setWarnings( warnings );
  }

  /************************************* validatePartialDates ************************************/
  private static void validatePartialDates( int row, TaskTiming timing ) throws IOException
  {
    // validate partial dates while allowing a known normal finish after rounding fails
    if ( timing.getRoundedEnd() != null && timing.getEndStatus() != null )
      throw new IOException( "Rounded finish conflicts with end status for scheduled task " + row );

    // an entered date can still be shown with a conflict; compare validated dates only
    DateTime start = timing.getStart();
    DateTime finish = timing.getEnd();
    if ( start != null && finish != null && timing.getStartStatus() == null && timing.getEndStatus() == null
        && start.toSerialMilliseconds() > finish.toSerialMilliseconds() )
      throw new IOException( "Finish precedes start for scheduled task " + row );
  }

  /*************************************** validateComplete **************************************/
  private static void validateComplete( Task task, int row, boolean emptyProject, TaskTiming timing,
      TaskCalculatedValues values ) throws IOException
  {
    // require the dates and quantities expected for a complete result
    if ( values.getWorkMillis() == null || values.getWorkDays() == null )
      throw new IOException( "Missing calculated work for scheduled task " + row );
    if ( emptyProject )
    {
      // an empty calculation can complete without producing any project dates
      if ( timing.getStart() != null || timing.getEnd() != null || timing.getRoundedEnd() != null )
        throw new IOException( "Empty project cannot have scheduled dates" );
      return;
    }

    if ( timing.getStart() == null || timing.getRoundedEnd() == null || timing.getStartStatus() != null
        || timing.getEndStatus() != null
        || timing.getStart().toSerialMilliseconds() > timing.getEnd().toSerialMilliseconds() )
      throw new IOException( "Incomplete dates for scheduled task " + row );

    Unit unit = row == 0 ? Unit.DAYS : ( (TimeSpan) task.getValue( Task.FIELD.Duration.ordinal() ) ).getUnit();
    // elapsed tasks can have complete dates while their calculated duration is unavailable in this format
    Unit expected = switch ( unit )
    {
      case SECONDS, MINUTES, HOURS, DAYS -> unit;
      case WEEKS, MONTHS, YEARS -> null;
    };
    if ( values.getDurationUnit() != expected )
      throw new IOException( "Invalid calculated duration for scheduled task " + row );
  }

  /******************************************* attribute *****************************************/
  private static String attribute( XMLStreamReader xml, String name )
  {
    // read an unqualified attribute on the current element
    return xml.getAttributeValue( null, name );
  }

  /********************************************* date ********************************************/
  private static DateTime date( XMLStreamReader xml, String name ) throws IOException
  {
    // parse a cached date if the attribute is present
    String value = attribute( xml, name );
    if ( value == null )
      return null;
    DateTime date = DateTime.parse( value );
    if ( date == null )
      throw new IOException( "Missing date-time for " + name );
    return date;
  }

  /******************************************** number *******************************************/
  private static Double number( XMLStreamReader xml, String name )
  {
    // parse a cached quantity while preserving the distinction between missing and zero
    String value = attribute( xml, name );
    return value == null ? null : Double.valueOf( value );
  }
}
