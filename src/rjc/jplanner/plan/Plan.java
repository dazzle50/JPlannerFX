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

package rjc.jplanner.plan;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;

import rjc.jplanner.plan.calendars.Calendar;
import rjc.jplanner.plan.calendars.Calendars;
import rjc.jplanner.plan.days.DayType;
import rjc.jplanner.plan.days.DayTypes;
import rjc.jplanner.plan.resources.Resource;
import rjc.jplanner.plan.resources.Resources;
import rjc.jplanner.plan.schedule.AllocationInterval;
import rjc.jplanner.plan.schedule.AllocationQueries;
import rjc.jplanner.plan.schedule.AllocationQueries.OccupiedSegment;
import rjc.jplanner.plan.schedule.AllocationStore;
import rjc.jplanner.plan.schedule.TaskResult;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.Tasks;
import rjc.table.Utils;
import rjc.table.data.types.Date;
import rjc.table.data.types.DateTime;
import rjc.table.data.types.TimeInterval;

/*************************************************************************************************/
/*************************** Holds the complete data model for a plan ****************************/
/*************************************************************************************************/

public class Plan
{
  public enum ScheduleOutcome
  {
    NONE, COMPLETE, PARTIAL
  }

  private String          m_title;                 // plan title
  private DateTime        m_start;                 // plan default start date-time for scheduling
  private Calendar        m_calendar;              // plan default calendar
  private TimeSpan        m_endRounding;           // default end rounding copied into new tasks, null for none
  private String          m_datetimeFormat;        // format to display date-times
  private String          m_dateFormat;            // format to display dates
  private String          m_filename;              // filename when saved or loaded
  private String          m_fileLocation;          // file location
  private String          m_savedBy;               // who saved last
  private DateTime        m_savedWhen;             // when was last saved
  private String          m_notes;                 // plan notes

  private Tasks           tasks;                   // list of plan tasks
  private Resources       resources;               // list of plan resources
  private Calendars       calendars;               // list of plan calendars
  private DayTypes        daytypes;                // list of plan day types

  private AllocationStore m_allocations;           // retained immutable calculated resource-task allocation intervals
  private boolean         m_hasAllocationResults;  // whether the retained attempt measured allocations, including an empty result

  private ScheduleOutcome m_scheduleOutcome;       // outcome of the retained scheduling attempt
  private String          m_scheduleReason;        // reason the retained attempt is partial
  private String          m_preflightFailure;      // reason the latest scheduling request was rejected
  private boolean         m_scheduleOutOfDate;     // whether retained results precede relevant input changes
  private long            m_scheduleRevision;      // changes to retained results, independent of input history
  private long            m_scheduleInputRevision; // changes to inputs, including before the first attempt

  /**************************************** constructor ******************************************/
  public Plan()
  {
    // construct empty but usable Plan
    daytypes = new DayTypes();
    calendars = new Calendars( this );
    resources = new Resources( this );
    tasks = new Tasks( this );

    m_allocations = AllocationStore.empty();
    m_scheduleOutcome = ScheduleOutcome.NONE;

    m_title = "";
    m_datetimeFormat = "EEE dd/MM/yyyy HH:mm";
    m_dateFormat = "dd/MM/yyyy";
    m_filename = "";
    m_fileLocation = "";
    m_savedBy = "";
    m_notes = "";
  }

  /***************************************** toString ********************************************/
  @Override
  public String toString()
  {
    // return plan summary information
    return Utils.name( this ) + "[" + m_title + ", " + m_start + ", " + tasks.size() + " Tasks, " + resources.size()
        + " Resources, " + calendars.size() + " Calendars, " + daytypes.size() + " DayTypes]";
  }

  /**************************************** initialise *******************************************/
  public void initialise()
  {
    // initialise plan with default settings and contents
    daytypes.initialise();
    calendars.initialise();
    resources.initialise();
    tasks.initialise();
    resetCalculatedResults();

    // default calendar to first calendar (should be standard week)
    m_calendar = calendars.get( 0 );
    m_start = DateTime.now().endOf( TimeInterval.HOUR );
  }

  /******************************************** task *********************************************/
  public Task getTask( int index )
  {
    // return task corresponding to index
    return tasks.get( index );
  }

  public int getIndex( Task task )
  {
    return tasks.indexOf( task );
  }

  public Tasks getTasks()
  {
    return tasks;
  }

  /****************************************** resource *******************************************/
  public Resource getResource( int index )
  {
    // return resource corresponding to index
    return resources.get( index );
  }

  public int getIndex( Resource resource )
  {
    return resources.indexOf( resource );
  }

  public Resources getResources()
  {
    return resources;
  }

  /**************************************** getAllocations ***************************************/
  public AllocationStore getAllocations()
  {
    return m_allocations;
  }

  /**************************************** getAllocations ***************************************/
  public AllocationStore.Selection getAllocations( Task task )
  {
    return m_allocations.getAllocations( task );
  }

  /**************************************** getAllocations ***************************************/
  public AllocationStore.Selection getAllocations( Resource resource )
  {
    return m_allocations.getAllocations( resource );
  }

  /************************************ getOccupiedAllocations ***********************************/
  // whole rows with working time inside the half-open interval, keeping their measured credits.
  public AllocationStore.Selection getOccupiedAllocations( AllocationStore.Selection rows, long from, long to )
  {
    // interpret the selection only against the current measured schedule on this plan
    return AllocationQueries.occupiedRows( this, rows, from, to );
  }

  /************************************** getOccupiedSegments ************************************/
  // clipped dates for one current row; an edit or a new scheduling revision expires the iterator.
  public Iterator<OccupiedSegment> getOccupiedSegments( AllocationInterval row, long from, long to )
  {
    // traverse occupied working periods lazily within both the row and the half-open query
    return AllocationQueries.occupiedSegments( this, row, from, to );
  }

  /************************************** hasAllocationResults ***********************************/
  public boolean hasAllocationResults()
  {
    // distinguish a measured empty result from an attempt without allocation data
    return m_hasAllocationResults;
  }

  /************************************ hasCalculatedResults *************************************/
  public boolean hasCalculatedResults()
  {
    // older files can supply derived dates without a saved scheduling outcome
    if ( m_scheduleOutcome != ScheduleOutcome.NONE || m_hasAllocationResults )
      return true;
    if ( tasks.isEmpty() )
      return false;

    var hierarchy = tasks.buildHierarchy();
    for ( int row = 0; row < tasks.size(); row++ )
      if ( hasCalculatedDates( tasks.get( row ), row == 0 || hierarchy.hasChildren( row ) ) )
        return true;
    return false;
  }

  /************************************** hasCalculatedDates *************************************/
  private static boolean hasCalculatedDates( Task task, boolean summary )
  {
    // dates on summary rows are derived regardless of the stored task type
    var timing = task.getTiming();
    return timing.getRoundedEnd() != null
        || timing.getStart() != null && ( summary || !task.getTaskType().hasFixedStart() )
        || timing.getEnd() != null && ( summary || !task.getTaskType().hasFixedEnd() );
  }

  /************************************* clearAllocationResults **********************************/
  public void clearAllocationResults()
  {
    // discard both the intervals and their measurement status
    m_allocations = AllocationStore.empty();
    m_hasAllocationResults = false;
  }

  /************************************* getScheduleOutcome **************************************/
  public ScheduleOutcome getScheduleOutcome()
  {
    return m_scheduleOutcome;
  }

  /************************************** getScheduleReason **************************************/
  public String getScheduleReason()
  {
    return m_scheduleReason;
  }

  /********************************* getSchedulePreflightFailure *********************************/
  public String getSchedulePreflightFailure()
  {
    // return the transient rejection reason for the report banner
    return m_preflightFailure;
  }

  /********************************* setSchedulePreflightFailure *********************************/
  public void setSchedulePreflightFailure( String reason )
  {
    // record the rejection without changing retained results or their revision
    m_preflightFailure = reason;
  }

  /************************************* isScheduleOutOfDate *************************************/
  public boolean isScheduleOutOfDate()
  {
    return m_scheduleOutOfDate;
  }

  /************************************* getScheduleRevision *************************************/
  public long getScheduleRevision()
  {
    // return the revision used to track changes to retained schedule results
    return m_scheduleRevision;
  }

  /*********************************** getScheduleInputRevision **********************************/
  public long getScheduleInputRevision()
  {
    // report changes to scheduling inputs independently of retained results
    return m_scheduleInputRevision;
  }

  /************************************* scheduleInputsChanged ***********************************/
  public void scheduleInputsChanged()
  {
    // record the edit even when there is no current result to mark stale
    m_scheduleInputRevision++;
    markScheduleOutOfDate();
  }

  /*************************************** publishSchedule ****************************************/
  public void publishSchedule( Map<Task, TaskResult> results, AllocationStore allocations, boolean measured,
      ScheduleOutcome outcome, String reason, boolean stale )
  {
    // validate the complete update before installing any retained fields
    validateScheduleOutcome( outcome, reason );
    Objects.requireNonNull( allocations, "allocations" );
    if ( !measured && allocations.size() != 0 )
      throw new IllegalArgumentException( "Allocation rows require measured results" );

    var hierarchy = tasks.buildHierarchy();
    var leaves = Collections.newSetFromMap( new IdentityHashMap<Task, Boolean>() );
    boolean emptyProject = !hierarchy.hasChildren( 0 );
    int count = 0;
    for ( int row = 0; row < tasks.size(); row++ )
    {
      Task task = tasks.get( row );
      if ( row != 0 && task.isBlank() )
        continue;
      TaskResult result = results.get( task );
      if ( result == null )
        throw new IllegalArgumentException( "Missing schedule result for task " + row );
      boolean summary = row == 0 || hierarchy.hasChildren( row );
      if ( !summary )
        leaves.add( task );
      result.validateIntrinsic( row );
      if ( !stale )
        result.validateAgainstInputs( task, row, summary, outcome == ScheduleOutcome.COMPLETE, emptyProject );
      count++;
    }
    if ( results.size() != count )
      throw new IllegalArgumentException( "Schedule results include tasks outside this plan's active outline" );

    // check captured identities, including the reserved Unassigned slot
    for ( int index = 0; index < allocations.getTaskParticipantCount(); index++ )
      if ( !leaves.contains( allocations.getTaskParticipant( index ) ) )
        throw new IllegalArgumentException( "Allocation must refer to a live leaf task" );
    if ( allocations.getResourceParticipantCount() != 0 )
    {
      if ( resources.isEmpty() || allocations.getResourceParticipant( 0 ) != resources.get( 0 ) )
        throw new IllegalArgumentException( "Allocation results require the Unassigned resource" );
      var named = Collections.newSetFromMap( new IdentityHashMap<Resource, Boolean>() );
      for ( int row = 1; row < resources.size(); row++ )
        if ( !resources.get( row ).isBlank() )
          named.add( resources.get( row ) );
      for ( int index = 1; index < allocations.getResourceParticipantCount(); index++ )
        if ( !named.contains( allocations.getResourceParticipant( index ) ) )
          throw new IllegalArgumentException( "Allocation must refer to a live named resource" );
      if ( !stale )
      {
        var unassigned = allocations.getAllocations( resources.get( 0 ) );
        for ( int row = 0; row < unassigned.size(); row++ )
          if ( unassigned.getTask( row ).getValue( Task.FIELD.Resources.ordinal() ) != null )
            throw new IllegalArgumentException( "Unassigned capacity requires an unassigned task" );
      }
    }

    // apply summary timing and preserve fixed leaf inputs before advertising the result
    for ( int row = 0; row < tasks.size(); row++ )
    {
      Task task = tasks.get( row );
      if ( row != 0 && task.isBlank() )
        continue;
      TaskResult result = results.get( task );
      tasks.setScheduledTiming( row, hierarchy, result.timing(), stale );
      task.setCalculatedValues( result.values() );
      task.setWarnings( result.warnings() );
    }
    m_allocations = allocations;
    m_hasAllocationResults = measured;
    recordScheduleOutcome( outcome, reason, stale );
  }

  /************************************ resetCalculatedResults ***********************************/
  public void resetCalculatedResults()
  {
    // clear the retained schedule and calculated task fields while preserving fixed inputs

    // resolve derived summary roles once before changing any task or retained allocation state
    boolean cleared = m_scheduleOutcome != ScheduleOutcome.NONE || m_hasAllocationResults;
    if ( !tasks.isEmpty() )
    {
      var hierarchy = tasks.buildHierarchy();
      for ( int index = 0; index < tasks.size(); index++ )
      {
        Task task = tasks.get( index );
        boolean summary = index == 0 || hierarchy.hasChildren( index );
        if ( !cleared )
          cleared = hasCalculatedDates( task, summary );
        task.resetCalculatedResults( summary );
      }
    }

    // clearing dates imported from an older file is also an unsaved result change
    if ( cleared )
      m_scheduleRevision++;
    clearAllocationResults();
    m_scheduleOutcome = ScheduleOutcome.NONE;
    m_scheduleReason = null;
    m_preflightFailure = null;
    m_scheduleOutOfDate = false;
  }

  /************************************ markScheduleOutOfDate ************************************/
  public void markScheduleOutOfDate()
  {
    // mark the retained schedule stale and record the change once

    // no retained attempt exists to become stale until a final outcome has been recorded
    if ( m_scheduleOutcome != ScheduleOutcome.NONE && !m_scheduleOutOfDate )
    {
      m_scheduleOutOfDate = true;
      m_scheduleRevision++;
    }
  }

  /************************************* setScheduleOutcome **************************************/
  public void setScheduleOutcome( ScheduleOutcome outcome, String reason )
  {
    // record the outcome of an aborted attempt or an independently prepared result
    validateScheduleOutcome( outcome, reason );
    recordScheduleOutcome( outcome, reason, false );
  }

  /************************************ validateScheduleOutcome **********************************/
  private static void validateScheduleOutcome( ScheduleOutcome outcome, String reason )
  {
    // require outcome metadata to be coherent before any schedule fields are changed
    Objects.requireNonNull( outcome, "outcome" );
    if ( outcome == ScheduleOutcome.NONE )
      throw new IllegalArgumentException( "Use resetCalculatedResults to clear a scheduling result" );
    if ( outcome == ScheduleOutcome.COMPLETE && reason != null )
      throw new IllegalArgumentException( "A complete scheduling outcome must not have a partial reason" );
    if ( outcome == ScheduleOutcome.PARTIAL && ( reason == null || reason.isBlank() ) )
      throw new IllegalArgumentException( "A partial scheduling outcome requires a reason" );
  }

  /************************************* recordScheduleOutcome ***********************************/
  private void recordScheduleOutcome( ScheduleOutcome outcome, String reason, boolean stale )
  {
    // update the revision once the result and its freshness have been installed
    m_scheduleOutcome = outcome;
    m_scheduleReason = reason;
    m_preflightFailure = null;
    m_scheduleOutOfDate = stale;
    m_scheduleRevision++;
  }

  /****************************************** calendar *******************************************/
  public Calendar getCalendar( int index )
  {
    // return calendar corresponding to index
    return calendars.get( index );
  }

  public int getIndex( Calendar calendar )
  {
    return calendars.indexOf( calendar );
  }

  public Calendars getCalendars()
  {
    return calendars;
  }

  /***************************************** getDayType ******************************************/
  public DayType getDayType( int index )
  {
    // return day-type corresponding to index
    return daytypes.get( index );
  }

  /****************************************** getIndex *******************************************/
  public int getIndex( DayType dayType )
  {
    return daytypes.indexOf( dayType );
  }

  /***************************************** getDayTypes *****************************************/
  public DayTypes getDayTypes()
  {
    return daytypes;
  }

  /****************************************** getTitle *******************************************/
  public String getTitle()
  {
    return m_title;
  }

  /****************************************** getNotes *******************************************/
  public String getNotes()
  {
    return m_notes;
  }

  /*************************************** getDefaultStart ***************************************/
  public DateTime getDefaultStart()
  {
    return m_start;
  }

  /************************************ getEarliestTaskStart *************************************/
  public DateTime getEarliestTaskStart()
  {
    // find the earliest available start, skipping the overall-project task and blank rows
    DateTime earliest = null;
    for ( int index = 1; index < tasks.size(); index++ )
    {
      Task task = tasks.get( index );
      if ( task.isBlank() )
        continue;

      DateTime start = task.getDisplayStart();
      if ( start != null && ( earliest == null || start.compareTo( earliest ) < 0 ) )
        earliest = start;
    }

    return earliest;
  }

  /************************************** getLatestTaskEnd ***************************************/
  public DateTime getLatestTaskEnd()
  {
    // find the latest available end, skipping the overall-project task and blank rows
    DateTime latest = null;
    for ( int index = 1; index < tasks.size(); index++ )
    {
      Task task = tasks.get( index );
      if ( task.isBlank() )
        continue;

      DateTime end = task.getDisplayEnd();
      if ( end != null && ( latest == null || end.compareTo( latest ) > 0 ) )
        latest = end;
    }

    return latest;
  }

  /************************************** getDefaultCalendar *************************************/
  public Calendar getDefaultCalendar()
  {
    return m_calendar;
  }

  /************************************ getDefaultEndRounding ************************************/
  public TimeSpan getDefaultEndRounding()
  {
    return TimeSpan.copyOf( m_endRounding );
  }

  /************************************** getDateTimeFormat **************************************/
  public String getDateTimeFormat()
  {
    return m_datetimeFormat;
  }

  /**************************************** getDateFormat ****************************************/
  public String getDateFormat()
  {
    return m_dateFormat;
  }

  /***************************************** getFilename *****************************************/
  public String getFilename()
  {
    return m_filename;
  }

  /*************************************** getFileLocation ***************************************/
  public String getFileLocation()
  {
    return m_fileLocation;
  }

  /***************************************** getSavedBy ******************************************/
  public String getSavedBy()
  {
    return m_savedBy;
  }

  /**************************************** getSavedWhen *****************************************/
  public DateTime getSavedWhen()
  {
    return m_savedWhen;
  }

  /******************************************* setNotes ******************************************/
  public void setNotes( String notes )
  {
    m_notes = notes;
  }

  /******************************************* setTitle ******************************************/
  public void setTitle( String title )
  {
    m_title = title;
  }

  /*************************************** setDefaultStart ***************************************/
  public void setDefaultStart( DateTime start )
  {
    // set the default start and mark retained results stale if it changes
    if ( !Objects.equals( m_start, start ) )
      scheduleInputsChanged();
    m_start = start;
  }

  /************************************** setDefaultCalendar *************************************/
  public void setDefaultCalendar( Calendar calendar )
  {
    // set the default calendar and mark retained results stale if its identity changes
    if ( m_calendar != calendar )
      scheduleInputsChanged();
    m_calendar = calendar;
  }

  /************************************ setDefaultEndRounding ************************************/
  public void setDefaultEndRounding( TimeSpan rounding )
  {
    // validate before assignment so a rejected default leaves the current value intact
    TimeSpan span = TimeSpan.parse( rounding );
    if ( span != null && span.getQuantity() == 0 )
      throw new IllegalArgumentException( "End rounding must be positive; use None for no rounding" );
    m_endRounding = span;
  }

  /*************************************** setDateTimeFormat *************************************/
  public void setDateTimeFormat( String DTformat )
  {
    // store only formats that can display a date-time
    validateDateTimeFormat( DTformat );
    m_datetimeFormat = DTformat;
  }

  /************************************** validateDateTimeFormat **********************************/
  public static void validateDateTimeFormat( String format )
  {
    // use the application formatter so XML and Plan Properties accept the same patterns
    if ( format == null || format.isBlank() )
      throw new IllegalArgumentException( "Date-time format is blank" );
    DateTime.of( 2000, 1, 1, 12, 0, 0 ).format( format );
  }

  /**************************************** setDateFormat ****************************************/
  public void setDateFormat( String Dformat )
  {
    // store only formats that can display a date without a time
    validateDateFormat( Dformat );
    m_dateFormat = Dformat;
  }

  /**************************************** validateDateFormat ************************************/
  public static void validateDateFormat( String format )
  {
    // validate using a date so patterns that require a time are rejected here
    if ( format == null || format.isBlank() )
      throw new IllegalArgumentException( "Date format is blank" );
    Date.of( 2000, 1, 1 ).format( format );
  }

  /***************************************** setFilename *****************************************/
  public void setFilename( String filename )
  {
    m_filename = filename;
  }

  /*************************************** setFileLocation ***************************************/
  public void setFileLocation( String fileLocation )
  {
    m_fileLocation = fileLocation;
  }

  /***************************************** setSavedBy ******************************************/
  public void setSavedBy( String who )
  {
    m_savedBy = who;
  }

  /***************************************** setSavedWhen ****************************************/
  public void setSavedWhen( DateTime when )
  {
    m_savedWhen = when;
  }

}
